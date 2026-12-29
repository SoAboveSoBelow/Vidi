package eu.kanade.presentation.anime.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.automirrored.outlined.LabelOff
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BookmarkRemove
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Done
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FileDownloadOff
import androidx.compose.material.icons.outlined.NewLabel
import androidx.compose.material.icons.outlined.RemoveDone
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.request.ImageRequest
import coil3.request.crossfade
import eu.kanade.presentation.components.FileEncryption
import eu.kanade.tachiyomi.data.download.model.Download
import me.saket.swipe.SwipeableActionsBox
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.presentation.core.components.material.DISABLED_ALPHA
import tachiyomi.presentation.core.components.material.SECONDARY_ALPHA
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.nowPlayingBackground
import tachiyomi.presentation.core.util.secondaryItemAlpha
import tachiyomi.presentation.core.util.selectedBackground

@Composable
fun AnimeEpisodeListItem(
    title: String,
    date: String?,
    watchProgress: String?,
    scanlator: String?,
    // AY -->
    summary: String?,
    previewUrl: String?,
    // <-- AY
    seen: Boolean,
    bookmark: Boolean,
    // AY -->
    fillermark: Boolean,
    // <-- AY
    selected: Boolean,
    // AY -->
    isAnyEpisodeSelected: Boolean,
    // <-- AY
    downloadIndicatorEnabled: Boolean,
    downloadStateProvider: () -> Download.State,
    downloadProgressProvider: () -> Int,
    episodeSwipeStartAction: LibraryPreferences.EpisodeSwipeAction,
    episodeSwipeEndAction: LibraryPreferences.EpisodeSwipeAction,
    onLongClick: () -> Unit,
    onClick: () -> Unit,
    // AM (EPISODE_NAMES) -->
    // Null keeps combinedClickable's onDoubleClick null, which matters: a
    // non-null one makes detectTapGestures hold every single tap for the
    // double-tap timeout before it can commit to onClick. Callers that have
    // no double-tap action must pass null rather than an empty lambda, or
    // every tap in the list pays that delay for nothing.
    onDoubleClick: (() -> Unit)? = null,
    onDoubleClickLabel: String? = null,
    // <-- AM (EPISODE_NAMES)
    onDownloadClick: ((EpisodeDownloadAction) -> Unit)?,
    onEpisodeSwipe: (LibraryPreferences.EpisodeSwipeAction) -> Unit,
    // AM (FILE_SIZE) -->
    fileSize: Long?,
    // <-- AM (FILE_SIZE)
    // AM (TRASH)
    trashed: Boolean = false,
    // AM (REDOWNLOAD)
    canRedownload: Boolean = true,
    // AM (ENCRYPT_ONE)
    encryption: FileEncryption = FileEncryption(),
    // AM (MINIMAL_EPISODE_LIST) -->
    minimalView: Boolean = false,
    // <-- AM (MINIMAL_EPISODE_LIST)
    // AM (NOW_PLAYING_INDICATOR) -->
    isCurrentlyPlaying: Boolean = false,
    // <-- AM (NOW_PLAYING_INDICATOR)
    modifier: Modifier = Modifier,
    // AM (DOWNLOADS_HAVE_THEIR_PICTURES)
    /** What to draw should there be nothing to be had at [previewUrl]. */
    otherPreviewUrl: String? = null,
) {
    val start = getSwipeAction(
        action = episodeSwipeStartAction,
        seen = seen,
        bookmark = bookmark,
        // AY -->
        fillermark = fillermark,
        // <-- AY
        downloadState = downloadStateProvider(),
        background = MaterialTheme.colorScheme.primaryContainer,
        onSwipe = { onEpisodeSwipe(episodeSwipeStartAction) },
    )
    val end = getSwipeAction(
        action = episodeSwipeEndAction,
        seen = seen,
        bookmark = bookmark,
        // AY -->
        fillermark = fillermark,
        // <-- AY
        downloadState = downloadStateProvider(),
        background = MaterialTheme.colorScheme.primaryContainer,
        onSwipe = { onEpisodeSwipe(episodeSwipeEndAction) },
    )

    // AM (EPISODE_NAMES) -->
    val doubleClickAction = onDoubleClick
    // <-- AM (EPISODE_NAMES)

    // AM (SWIPE_GESTURE) -->
    SwipeBox(
        start = start,
        end = end,
        modifier = modifier,
    ) {
        // <-- AM (SWIPE_GESTURE)
        Row(
            // AY -->
            verticalAlignment = Alignment.CenterVertically,
            // <-- AY
            modifier = Modifier
                .selectedBackground(selected)
                // AM (NOW_PLAYING_INDICATOR) -->
                .nowPlayingBackground(isCurrentlyPlaying)
                // <-- AM (NOW_PLAYING_INDICATOR)
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = onLongClick,
                    // AM (EPISODE_NAMES) -->
                    onDoubleClick = onDoubleClick,
                    // <-- AM (EPISODE_NAMES)
                )
                // AM (EPISODE_NAMES) -->
                // combinedClickable maps onClick and onLongClick into
                // semantics but has no mapping for a double click, and
                // double-tap is TalkBack's own activation gesture, so the
                // gesture is unreachable with a screen reader. This exposes
                // the same action through the accessibility actions menu.
                .then(
                    doubleClickAction?.let { action ->
                        Modifier.semantics {
                            customActions = listOf(
                                CustomAccessibilityAction(
                                    label = onDoubleClickLabel.orEmpty(),
                                    action = {
                                        action()
                                        true
                                    },
                                ),
                            )
                        }
                    } ?: Modifier,
                )
                // <-- AM (EPISODE_NAMES)
                .padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 12.dp),
        ) {
            // AY -->
            if (previewUrl.isNullOrBlank() && summary.isNullOrBlank()) {
                SimpleEpisodeListItemImpl(
                    title = title,
                    date = date,
                    watchProgress = watchProgress,
                    fillermark = fillermark,
                    scanlator = scanlator,
                    seen = seen,
                    bookmark = bookmark,
                    downloadIndicatorEnabled = downloadIndicatorEnabled,
                    downloadStateProvider = downloadStateProvider,
                    downloadProgressProvider = downloadProgressProvider,
                    onDownloadClick = onDownloadClick,
                    // AM (FILE_SIZE) -->
                    fileSize = fileSize,
                    // <-- AM (FILE_SIZE)
                    // AM (TRASH)
                    trashed = trashed,
                    // AM (REDOWNLOAD)
                    canRedownload = canRedownload,
                    // AM (ENCRYPT_ONE)
                    encryption = encryption,
                    // AM (MINIMAL_EPISODE_LIST) -->
                    minimalView = minimalView,
                    // <-- AM (MINIMAL_EPISODE_LIST)
                )
                return@Row
            }

            Column {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // AM (MINIMAL_EPISODE_LIST) -->
                    EpisodeThumbnail(
                        previewUrl = previewUrl,
                        // AM (DOWNLOADS_HAVE_THEIR_PICTURES)
                        otherPreviewUrl = otherPreviewUrl,
                        watchProgress = watchProgress.takeIf { minimalView },
                    )
                    // <-- AM (MINIMAL_EPISODE_LIST)

                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            val titleLines = if (previewUrl == null) 1 else 2
                            Text(
                                text = title,
                                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 14.sp),
                                modifier = Modifier.weight(1f),
                                maxLines = titleLines,
                                minLines = titleLines,
                                overflow = TextOverflow.Ellipsis,
                                color = LocalContentColor.current.copy(alpha = if (seen) DISABLED_ALPHA else 1f),
                            )

                            if (previewUrl == null && !minimalView) {
                                BookmarkDownloadIcons(
                                    bookmark = bookmark,
                                    downloadIndicatorEnabled = downloadIndicatorEnabled,
                                    downloadStateProvider = downloadStateProvider,
                                    downloadProgressProvider = downloadProgressProvider,
                                    onDownloadClick = onDownloadClick,
                                    // AM (FILE_SIZE) -->
                                    fileSize = fileSize,
                                    // <-- AM (FILE_SIZE)
                                    // AM (TRASH)
                                    trashed = trashed,
                                    // AM (REDOWNLOAD)
                                    canRedownload = canRedownload,
                                    // AM (ENCRYPT_ONE)
                                    encryption = encryption,
                                )
                            }
                        }

                        // AM (MINIMAL_EPISODE_LIST) -->
                        if (minimalView) {
                            // Placed under the title, inside the space next to the
                            // thumbnail (which is taller than the 2-line title), so
                            // it doesn't grow the row's overall height.
                            Row(
                                horizontalArrangement = Arrangement.End,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                BookmarkDownloadIcons(
                                    bookmark = bookmark,
                                    downloadIndicatorEnabled = downloadIndicatorEnabled,
                                    downloadStateProvider = downloadStateProvider,
                                    downloadProgressProvider = downloadProgressProvider,
                                    onDownloadClick = onDownloadClick,
                                    // AM (FILE_SIZE) -->
                                    fileSize = fileSize,
                                    // <-- AM (FILE_SIZE)
                                    // AM (TRASH)
                                    trashed = trashed,
                                    // AM (REDOWNLOAD)
                                    canRedownload = canRedownload,
                                    // AM (ENCRYPT_ONE)
                                    encryption = encryption,
                                )
                            }
                        }
                        // <-- AM (MINIMAL_EPISODE_LIST)

                        EpisodeSummary(
                            seen = seen,
                            isAnyEpisodeSelected = isAnyEpisodeSelected,
                            summary = summary,
                        )
                    }
                }

                // AM (MINIMAL_EPISODE_LIST) -->
                if (!minimalView) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        EpisodeInformation(
                            seen = seen,
                            date = date,
                            watchProgress = watchProgress,
                            fillermark = fillermark,
                            scanlator = scanlator,
                        )

                        if (previewUrl != null) {
                            BookmarkDownloadIcons(
                                bookmark = bookmark,
                                downloadIndicatorEnabled = downloadIndicatorEnabled,
                                downloadStateProvider = downloadStateProvider,
                                downloadProgressProvider = downloadProgressProvider,
                                onDownloadClick = onDownloadClick,
                                // AM (FILE_SIZE) -->
                                fileSize = fileSize,
                                // <-- AM (FILE_SIZE)
                                // AM (TRASH)
                                trashed = trashed,
                                // AM (REDOWNLOAD)
                                canRedownload = canRedownload,
                                // AM (ENCRYPT_ONE)
                                encryption = encryption,
                            )
                        }
                    }
                }
                // <-- AM (MINIMAL_EPISODE_LIST)
            }
            // <-- AY
        }
    }
}

// AM (SWIPE_GESTURE) -->
/**
 * Wraps a row in its swipe actions, and only then.
 *
 * With no action on either side there is nothing to swipe to, but the box's own
 * horizontal draggable takes the gesture regardless: the row shifts a little and goes
 * nowhere, and no ancestor ever sees the drag. That is harmless on a plain screen and
 * not harmless inside a pager - on the download queue's tabs it makes swiping between
 * queue and hold a fight with every row under the finger - so the box goes in only
 * when it has something to reveal.
 */
// AM (PLAYLIST_SWIPE_ACTIONS): internal for the same reason as getSwipeAction -
// the player's rows swipe through this box, including its no-actions bypass.
@Composable
internal fun SwipeBox(
    start: me.saket.swipe.SwipeAction?,
    end: me.saket.swipe.SwipeAction?,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    if (start == null && end == null) {
        Box(modifier = modifier) { content() }
        return
    }

    SwipeableActionsBox(
        modifier = modifier.clipToBounds(),
        startActions = listOfNotNull(start),
        endActions = listOfNotNull(end),
        swipeThreshold = swipeActionThreshold,
        backgroundUntilSwipeThreshold = MaterialTheme.colorScheme.surfaceContainerLowest,
    ) {
        content()
    }
}
// <-- AM (SWIPE_GESTURE)

// AY -->
@Composable
private fun RowScope.SimpleEpisodeListItemImpl(
    title: String,
    date: String?,
    watchProgress: String?,
    fillermark: Boolean,
    scanlator: String?,
    seen: Boolean,
    bookmark: Boolean,
    downloadIndicatorEnabled: Boolean,
    downloadStateProvider: () -> Download.State,
    downloadProgressProvider: () -> Int,
    onDownloadClick: ((EpisodeDownloadAction) -> Unit)?,
    // AM (FILE_SIZE) -->
    fileSize: Long?,
    // <-- AM (FILE_SIZE)
    // AM (TRASH)
    trashed: Boolean = false,
    // AM (REDOWNLOAD)
    canRedownload: Boolean = true,
    // AM (ENCRYPT_ONE)
    encryption: FileEncryption = FileEncryption(),
    // AM (MINIMAL_EPISODE_LIST) -->
    minimalView: Boolean = false,
    // <-- AM (MINIMAL_EPISODE_LIST)
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(if (fillermark) 0.dp else 6.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = LocalContentColor.current.copy(alpha = if (seen) DISABLED_ALPHA else 1f),
        )

        // AM (MINIMAL_EPISODE_LIST) -->
        EpisodeInformation(
            seen = seen,
            date = date.takeIf { !minimalView },
            watchProgress = watchProgress,
            fillermark = fillermark && !minimalView,
            scanlator = scanlator.takeIf { !minimalView },
        )
        // <-- AM (MINIMAL_EPISODE_LIST)
    }

    BookmarkDownloadIcons(
        bookmark = bookmark,
        downloadIndicatorEnabled = downloadIndicatorEnabled,
        downloadStateProvider = downloadStateProvider,
        downloadProgressProvider = downloadProgressProvider,
        onDownloadClick = onDownloadClick,
        // AM (FILE_SIZE) -->
        fileSize = fileSize,
        // <-- AM (FILE_SIZE)
        // AM (TRASH)
        trashed = trashed,
        // AM (REDOWNLOAD)
        canRedownload = canRedownload,
        // AM (ENCRYPT_ONE)
        encryption = encryption,
    )
}
// <-- AY

@Composable
// AM (PLAYLIST_SWIPE_ACTIONS): internal so the player's playlist rows resolve
// swipes through this same function rather than growing a second copy that
// could drift from what the entry list does.
internal fun getSwipeAction(
    action: LibraryPreferences.EpisodeSwipeAction,
    seen: Boolean,
    bookmark: Boolean,
    // AY -->
    fillermark: Boolean,
    // <-- AY
    downloadState: Download.State,
    background: Color,
    onSwipe: () -> Unit,
): me.saket.swipe.SwipeAction? {
    return when (action) {
        LibraryPreferences.EpisodeSwipeAction.ToggleSeen -> swipeAction(
            icon = if (!seen) Icons.Outlined.Done else Icons.Outlined.RemoveDone,
            background = background,
            isUndo = seen,
            onSwipe = onSwipe,
        )
        LibraryPreferences.EpisodeSwipeAction.ToggleBookmark -> swipeAction(
            icon = if (!bookmark) Icons.Outlined.BookmarkAdd else Icons.Outlined.BookmarkRemove,
            background = background,
            isUndo = bookmark,
            onSwipe = onSwipe,
        )
        // AY -->
        LibraryPreferences.EpisodeSwipeAction.ToggleFillermark -> swipeAction(
            icon = if (!fillermark) Icons.Outlined.NewLabel else Icons.AutoMirrored.Outlined.LabelOff,
            background = background,
            isUndo = fillermark,
            onSwipe = onSwipe,
        )
        // <-- AY
        LibraryPreferences.EpisodeSwipeAction.Download -> swipeAction(
            icon = when (downloadState) {
                Download.State.NOT_DOWNLOADED, Download.State.ERROR -> Icons.Outlined.Download
                Download.State.QUEUE, Download.State.DOWNLOADING -> Icons.Outlined.FileDownloadOff
                Download.State.DOWNLOADED -> Icons.Outlined.Delete
            },
            background = background,
            onSwipe = onSwipe,
        )
        LibraryPreferences.EpisodeSwipeAction.Disabled -> null
    }
}

// AY -->
@Composable
fun NextEpisodeAiringListItem(
    title: String,
    date: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 14.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.alpha(SECONDARY_ALPHA),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(modifier = Modifier.alpha(SECONDARY_ALPHA)) {
                ProvideTextStyle(
                    value = MaterialTheme.typography.bodySmall,
                ) {
                    Text(
                        text = date,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}
// <-- AY

private fun swipeAction(
    onSwipe: () -> Unit,
    icon: ImageVector,
    background: Color,
    isUndo: Boolean = false,
): me.saket.swipe.SwipeAction {
    return me.saket.swipe.SwipeAction(
        icon = {
            Icon(
                modifier = Modifier.padding(16.dp),
                imageVector = icon,
                tint = contentColorFor(background),
                contentDescription = null,
            )
        },
        background = background,
        onSwipe = onSwipe,
        isUndo = isUndo,
    )
}

private val swipeActionThreshold = 56.dp

// AY -->
@Composable
private fun EpisodeThumbnail(
    previewUrl: String?,
    // AM (DOWNLOADS_HAVE_THEIR_PICTURES)
    otherPreviewUrl: String? = null,
    // AM (MINIMAL_EPISODE_LIST) -->
    watchProgress: String? = null,
    // <-- AM (MINIMAL_EPISODE_LIST)
) {
    val targetWidth = ((LocalConfiguration.current.screenWidthDp * 0.4f).coerceAtMost(250f))
    if (previewUrl != null) {
        // AM (DOWNLOADS_HAVE_THEIR_PICTURES)
        var isUnreadable by remember(previewUrl) { mutableStateOf(false) }
        Box(
            modifier = Modifier
                .width(targetWidth.dp)
                .padding(end = 8.dp),
        ) {
            AnimeCover.Thumb(
                modifier = Modifier.fillMaxWidth(),
                data = ImageRequest.Builder(LocalContext.current)
                    .data(otherPreviewUrl?.takeIf { isUnreadable } ?: previewUrl)
                    .crossfade(true)
                    .listener(onError = { _, _ -> isUnreadable = true })
                    .build(),
            )

            // AM (MINIMAL_EPISODE_LIST) -->
            if (watchProgress != null) {
                Text(
                    text = watchProgress,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .background(
                            color = Color.Black.copy(alpha = 0.6f),
                            shape = MaterialTheme.shapes.extraSmall,
                        )
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
            // <-- AM (MINIMAL_EPISODE_LIST)
        }
    }
}

@Composable
private fun EpisodeSummary(
    seen: Boolean,
    isAnyEpisodeSelected: Boolean,
    summary: String?,
) {
    var expandSummary by remember { mutableStateOf(false) }
    if (summary != null) {
        Text(
            text = summary,
            style = MaterialTheme.typography.labelMedium,
            maxLines = if (expandSummary) Int.MAX_VALUE else 3,
            minLines = 3,
            fontWeight = FontWeight.Normal,
            fontSize = 10.sp,
            lineHeight = 11.sp,
            overflow = TextOverflow.Ellipsis,
            color = LocalContentColor.current.copy(
                alpha = if (seen) DISABLED_ALPHA else SECONDARY_ALPHA,
            ),
            modifier = Modifier.padding(bottom = 4.dp, start = 4.dp, end = 4.dp)
                .then(
                    if (isAnyEpisodeSelected) {
                        Modifier
                    } else {
                        Modifier.clickable { expandSummary = !expandSummary }
                    },
                ),
        )
    }
}

@Composable
private fun EpisodeInformation(
    seen: Boolean,
    date: String?,
    watchProgress: String?,
    fillermark: Boolean,
    scanlator: String?,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val subtitleStyle = MaterialTheme.typography.bodySmall
            .merge(color = LocalContentColor.current.copy(alpha = if (seen) DISABLED_ALPHA else SECONDARY_ALPHA))
        ProvideTextStyle(value = subtitleStyle) {
            if (fillermark) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Label,
                    contentDescription = stringResource(AYMR.strings.filler),
                    tint = MaterialTheme.colorScheme.tertiary.copy(alpha = subtitleStyle.alpha),
                    modifier = Modifier.padding(end = 4.dp),
                )
                Text(
                    text = stringResource(AYMR.strings.filler),
                    maxLines = 1,
                    color = MaterialTheme.colorScheme.tertiary.copy(alpha = subtitleStyle.alpha),
                    modifier = Modifier.padding(end = 4.dp),
                )
            }
            if (date != null) {
                Text(
                    text = date,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (watchProgress != null || scanlator != null) DotSeparatorText()
            }
            if (watchProgress != null) {
                Text(
                    text = watchProgress,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = LocalContentColor.current.copy(alpha = DISABLED_ALPHA),
                )
                if (scanlator != null) DotSeparatorText()
            }
            if (scanlator != null) {
                Text(
                    text = scanlator,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun BookmarkDownloadIcons(
    bookmark: Boolean,
    downloadIndicatorEnabled: Boolean,
    downloadStateProvider: () -> Download.State,
    downloadProgressProvider: () -> Int,
    onDownloadClick: ((EpisodeDownloadAction) -> Unit)?,
    // AM (FILE_SIZE) -->
    fileSize: Long?,
    // <-- AM (FILE_SIZE)
    // AM (TRASH)
    trashed: Boolean = false,
    // AM (REDOWNLOAD)
    canRedownload: Boolean = true,
    // AM (ENCRYPT_ONE)
    encryption: FileEncryption = FileEncryption(),
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (bookmark) {
            Icon(
                imageVector = Icons.Filled.Bookmark,
                contentDescription = stringResource(MR.strings.action_filter_bookmarked),
                modifier = Modifier
                    .secondaryItemAlpha()
                    .padding(start = 4.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }

        EpisodeDownloadIndicator(
            enabled = downloadIndicatorEnabled,
            modifier = Modifier
                .padding(start = 4.dp),
            downloadStateProvider = downloadStateProvider,
            downloadProgressProvider = downloadProgressProvider,
            onClick = { onDownloadClick?.invoke(it) },
            // AM (FILE_SIZE) -->
            fileSize = fileSize,
            // <-- AM (FILE_SIZE)
            // AM (TRASH)
            trashed = trashed,
            // AM (REDOWNLOAD)
            canRedownload = canRedownload,
            // AM (ENCRYPT_ONE)
            encryption = encryption,
        )
    }
}

@Preview
@Composable
fun AnimeEpisodeListItemPreview() {
    AnimeEpisodeListItem(
        title = "Ep. 1 - To You, 2000 Years in the Future: The Fall of Zhiganshina (1)",
        date = "7/4/13",
        watchProgress = null,
        scanlator = null,
        summary = "As Titans continue to rampage, the townspeople gather at the inner gate. But a new Titan breaks " +
            "through and this one is unlike the others. Source: crunchyroll",
        previewUrl = null,
        seen = false,
        bookmark = false,
        fillermark = true,
        selected = false,
        isAnyEpisodeSelected = false,
        downloadIndicatorEnabled = true,
        downloadStateProvider = { Download.State.NOT_DOWNLOADED },
        downloadProgressProvider = { 0 },
        episodeSwipeStartAction = LibraryPreferences.EpisodeSwipeAction.Disabled,
        episodeSwipeEndAction = LibraryPreferences.EpisodeSwipeAction.Disabled,
        onLongClick = {},
        onClick = {},
        onDownloadClick = {},
        onEpisodeSwipe = {},
        // AM (FILE_SIZE) -->
        fileSize = null,
        // <-- AM (FILE_SIZE)
    )
}
// <-- AY
