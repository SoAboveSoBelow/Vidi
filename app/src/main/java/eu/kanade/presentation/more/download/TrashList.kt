// AM (TRASH) -->
package eu.kanade.presentation.more.download

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import animiru.domain.trash.model.TrashedItem
import eu.kanade.presentation.anime.components.AnimeEpisodeListItem
import eu.kanade.presentation.anime.components.BottomActionBar
import eu.kanade.presentation.anime.components.BottomActionItem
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
 * The same rows as the queue and hold lists, so the three tabs of this area
 * read alike - only the actions differ. Every row shows as not-downloaded,
 * because as far as the rest of the app is concerned that is what being here
 * means, even though the file is still there.
 *
 * Selection works as it does everywhere else: long press selects and a second
 * long press extends the range, a tap opens the entry or toggles the row once
 * something is selected, and the actions are in the bar at the bottom. The
 * entry headers are inert, as the updates list's date headers are.
 */
@Composable
fun TrashList(
    groups: List<TrashGroup>,
    selectedIds: Set<Long>,
    selectionMode: Boolean,
    contentPadding: PaddingValues,
    onItemSelected: (TrashedItem, Boolean, Boolean) -> Unit,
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
                val selected = item.id in selectedIds
                TrashRow(
                    item = item,
                    // A whole entry has no episode name to show, and its own
                    // title is already the group header above it - so the row
                    // says what it is instead of repeating that.
                    title = item.subtitle ?: stringResource(AMMR.strings.am_trash_whole_entry),
                    selected = selected,
                    selectionMode = selectionMode,
                    onLongClick = { onItemSelected(item, !selected, true) },
                    onClick = {
                        if (selectionMode) {
                            onItemSelected(item, !selected, false)
                        } else {
                            onOpenEntry(item)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun TrashRow(
    item: TrashedItem,
    title: String,
    selected: Boolean,
    selectionMode: Boolean,
    onLongClick: () -> Unit,
    onClick: () -> Unit,
) {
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
        selected = selected,
        isAnyEpisodeSelected = selectionMode,
        // Nothing here is downloadable from this screen: the copy is on the
        // device already, and what it needs is restoring, not fetching.
        downloadIndicatorEnabled = false,
        downloadStateProvider = { Download.State.NOT_DOWNLOADED },
        downloadProgressProvider = { 0 },
        episodeSwipeStartAction = LibraryPreferences.EpisodeSwipeAction.Disabled,
        episodeSwipeEndAction = LibraryPreferences.EpisodeSwipeAction.Disabled,
        onLongClick = onLongClick,
        onClick = onClick,
        onDownloadClick = null,
        onEpisodeSwipe = {},
        fileSize = item.size,
        minimalView = true,
    )
}

/**
 * The trash's two actions, in the bar every other selection in the app uses.
 *
 * Restore is first because it is the reason the trash exists; the permanent
 * delete is the one that cannot be taken back, and it asks before it runs.
 */
@Composable
fun TrashBottomActionBar(
    selected: List<TrashedItem>,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val actions = buildList {
        add(
            BottomActionItem(
                key = "restore",
                title = stringResource(AMMR.strings.am_action_restore),
                icon = Icons.Outlined.Restore,
                onClick = onRestore,
            ),
        )
        add(
            BottomActionItem(
                key = "delete_permanently",
                title = stringResource(AMMR.strings.am_action_delete_permanently),
                icon = Icons.Outlined.DeleteForever,
                onClick = onDelete,
            ),
        )
    }

    BottomActionBar(
        visible = selected.isNotEmpty(),
        actions = actions,
        modifier = modifier,
    )
}
// <-- AM (TRASH)
