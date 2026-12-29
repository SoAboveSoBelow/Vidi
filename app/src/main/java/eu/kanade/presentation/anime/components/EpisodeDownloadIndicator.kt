package eu.kanade.presentation.anime.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.presentation.components.DropdownMenu
import eu.kanade.presentation.components.FileEncryption
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.download.model.Download
import tachiyomi.i18n.MR
// AM (TRASH)
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.components.material.IconButtonTokens
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.secondaryItemAlpha
import java.math.BigDecimal
import java.math.RoundingMode

enum class EpisodeDownloadAction {
    START,
    START_NOW,
    CANCEL,

    // AM (PLANNED_DOWNLOADS)
    /** Take a queued download out of the queue and keep it on the hold list. */
    HOLD,
    DELETE,

    // AY -->
    SHOW_QUALITIES,
    // <-- AY

    // AM (TRASH) -->
    /** Take a trashed copy back out of the trash. */
    RESTORE,

    /** Delete a trashed copy for good, after confirming. */
    DELETE_PERMANENTLY,
    // <-- AM (TRASH)
}

@Composable
fun EpisodeDownloadIndicator(
    enabled: Boolean,
    downloadStateProvider: () -> Download.State,
    downloadProgressProvider: () -> Int,
    onClick: (EpisodeDownloadAction) -> Unit,
    // AM (FILE_SIZE) -->
    fileSize: Long?,
    // <-- AM (FILE_SIZE)
    // AM (TRASH) -->
    /**
     * The copy is in the trash: still on the device, already deleted as far as
     * everything else is concerned.
     *
     * Not a [Download.State] of its own, deliberately. That enum is the state
     * of a download JOB - queued, running, failed - and is persisted and
     * matched on in the queue; a file somebody deleted is not a job, and adding
     * it there would have every `when` in the download code answering a
     * question about the trash.
     */
    trashed: Boolean = false,
    // <-- AM (TRASH)
    // AM (REDOWNLOAD) -->
    /**
     * Whether holding this can offer the episode at a different quality.
     *
     * False for a local entry: its file came off the device rather than a
     * source, so there is no hoster to pick another quality from and the sheet
     * would open on an empty list.
     */
    canRedownload: Boolean = true,
    // <-- AM (REDOWNLOAD)
    // AM (ENCRYPT_ONE)
    encryption: FileEncryption = FileEncryption(),
    modifier: Modifier = Modifier,
) {
    // AM (TRASH): ahead of the state, because a trashed copy reports itself as
    // not downloaded - that is what being in the trash means - and would
    // otherwise draw as an ordinary "download this".
    if (trashed) {
        TrashedIndicator(
            enabled = enabled,
            modifier = modifier,
            onClick = onClick,
            fileSize = fileSize,
            // AM (REDOWNLOAD)
            canRedownload = canRedownload,
        )
        return
    }

    when (val downloadState = downloadStateProvider()) {
        Download.State.NOT_DOWNLOADED -> NotDownloadedIndicator(
            enabled = enabled,
            modifier = modifier,
            onClick = onClick,
            // AM (REDOWNLOAD)
            canRedownload = canRedownload,
        )
        Download.State.QUEUE, Download.State.DOWNLOADING -> DownloadingIndicator(
            enabled = enabled,
            modifier = modifier,
            downloadState = downloadState,
            downloadProgressProvider = downloadProgressProvider,
            onClick = onClick,
        )
        Download.State.DOWNLOADED -> DownloadedIndicator(
            enabled = enabled,
            modifier = modifier,
            onClick = onClick,
            // AM (FILE_SIZE) -->
            fileSize = fileSize,
            // <-- AM (FILE_SIZE)
            // AM (REDOWNLOAD)
            // AM (ENCRYPT_ONE): which a local entry has, if no other quality.
            canHold = canRedownload || encryption.canChange,
            encryption = encryption,
        )
        Download.State.ERROR -> ErrorIndicator(
            enabled = enabled,
            modifier = modifier,
            onClick = onClick,
        )
    }
}

@Composable
private fun NotDownloadedIndicator(
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: (EpisodeDownloadAction) -> Unit,
    // AM (REDOWNLOAD)
    canRedownload: Boolean = true,
) {
    Box(
        modifier = modifier
            .size(IconButtonTokens.StateLayerSize)
            .commonClickable(
                enabled = enabled,
                hapticFeedback = LocalHapticFeedback.current,
                // AY -->
                onLongClick = { if (canRedownload) onClick(EpisodeDownloadAction.SHOW_QUALITIES) },
                // <-- AY
                onClick = { onClick(EpisodeDownloadAction.START) },
            )
            .secondaryItemAlpha(),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_download_episode_24dp),
            contentDescription = stringResource(MR.strings.manga_download),
            modifier = Modifier.size(IndicatorSize),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DownloadingIndicator(
    enabled: Boolean,
    downloadState: Download.State,
    downloadProgressProvider: () -> Int,
    onClick: (EpisodeDownloadAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    var isMenuExpanded by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .size(IconButtonTokens.StateLayerSize)
            .commonClickable(
                enabled = enabled,
                hapticFeedback = LocalHapticFeedback.current,
                onLongClick = { onClick(EpisodeDownloadAction.CANCEL) },
                onClick = { isMenuExpanded = true },
            ),
        contentAlignment = Alignment.Center,
    ) {
        val arrowColor: Color
        val strokeColor = MaterialTheme.colorScheme.onSurfaceVariant
        val downloadProgress = downloadProgressProvider()
        val indeterminate = downloadState == Download.State.QUEUE ||
            (downloadState == Download.State.DOWNLOADING && downloadProgress == 0)
        if (indeterminate) {
            arrowColor = strokeColor
            CircularProgressIndicator(
                modifier = IndicatorModifier,
                color = strokeColor,
                strokeWidth = IndicatorStrokeWidth,
                trackColor = Color.Transparent,
                strokeCap = StrokeCap.Butt,
            )
        } else {
            arrowColor = progressPie(downloadProgress)
        }
        DropdownMenu(expanded = isMenuExpanded, onDismissRequest = { isMenuExpanded = false }) {
            DropdownMenuItem(
                text = { Text(text = stringResource(MR.strings.action_start_downloading_now)) },
                onClick = {
                    onClick(EpisodeDownloadAction.START_NOW)
                    isMenuExpanded = false
                },
            )
            DropdownMenuItem(
                text = { Text(text = stringResource(MR.strings.action_cancel)) },
                onClick = {
                    onClick(EpisodeDownloadAction.CANCEL)
                    isMenuExpanded = false
                },
            )
            // AM (PLANNED_DOWNLOADS)
            DropdownMenuItem(
                text = { Text(text = stringResource(AMMR.strings.action_move_to_hold)) },
                onClick = {
                    onClick(EpisodeDownloadAction.HOLD)
                    isMenuExpanded = false
                },
            )
        }
        Icon(
            imageVector = Icons.Outlined.ArrowDownward,
            contentDescription = null,
            modifier = ArrowModifier,
            tint = arrowColor,
        )
    }
}

// AM (ENCRYPT_ONE)
/** Fills up with [progress] percent. Returns the color to draw over it with. */
@Composable
private fun progressPie(progress: Int): Color {
    val strokeColor = MaterialTheme.colorScheme.onSurfaceVariant
    val animatedProgress by animateFloatAsState(
        targetValue = progress / 100f,
        animationSpec = ProgressIndicatorDefaults.ProgressAnimationSpec,
        label = "progress",
    )
    CircularProgressIndicator(
        progress = { animatedProgress },
        modifier = IndicatorModifier,
        color = strokeColor,
        strokeWidth = IndicatorSize / 2,
        trackColor = Color.Transparent,
        strokeCap = StrokeCap.Butt,
        gapSize = 0.dp,
    )
    return if (animatedProgress < 0.5f) strokeColor else MaterialTheme.colorScheme.background
}

@Composable
private fun DownloadedIndicator(
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: (EpisodeDownloadAction) -> Unit,
    // AM (FILE_SIZE) -->
    fileSize: Long?,
    // <-- AM (FILE_SIZE)
    // AM (REDOWNLOAD)
    canHold: Boolean = true,
    // AM (ENCRYPT_ONE)
    encryption: FileEncryption = FileEncryption(),
) {
    var isMenuExpanded by remember { mutableStateOf(false) }

    // AM (FILE_SIZE) -->
    if (fileSize != null) {
        Text(
            text = formatFileSize(fileSize),
            maxLines = 1,
            style = MaterialTheme.typography.bodyMedium
                .copy(color = MaterialTheme.colorScheme.primary, fontSize = 12.sp),
            modifier = Modifier.padding(all = 10.dp),
        )
    }
    // <-- AM (FILE_SIZE)

    Box(
        modifier = modifier
            .size(IconButtonTokens.StateLayerSize)
            .commonClickable(
                enabled = enabled,
                hapticFeedback = LocalHapticFeedback.current,
                // AM (REDOWNLOAD): the same hold that offers the qualities for
                // something not downloaded yet. Having it is the only way to
                // get a different quality of an episode you already have -
                // before this the answer was to delete it and download again,
                // which gives the file up before knowing the new one arrives.
                onLongClick = { if (canHold) onClick(EpisodeDownloadAction.SHOW_QUALITIES) },
                onClick = { isMenuExpanded = true },
            ),
        contentAlignment = Alignment.Center,
    ) {
        // AM (ENCRYPT_ONE) -->
        if (encryption.isChanging) {
            val strokeColor = MaterialTheme.colorScheme.onSurfaceVariant
            val lockColor = if (encryption.progress > 0) {
                progressPie(encryption.progress)
            } else {
                CircularProgressIndicator(
                    modifier = IndicatorModifier,
                    color = strokeColor,
                    strokeWidth = IndicatorStrokeWidth,
                    trackColor = Color.Transparent,
                    strokeCap = StrokeCap.Butt,
                )
                strokeColor
            }
            Icon(
                imageVector = Icons.Outlined.Lock,
                contentDescription = null,
                modifier = Modifier.size(IndicatorSize / 2),
                tint = lockColor,
            )
        } else {
            // <-- AM (ENCRYPT_ONE)
            Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = null,
                modifier = Modifier.size(IndicatorSize),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(expanded = isMenuExpanded, onDismissRequest = { isMenuExpanded = false }) {
            // AM (ENCRYPT_ONE) -->
            if (encryption.isChanging) {
                DropdownMenuItem(
                    text = { Text(text = stringResource(MR.strings.action_cancel)) },
                    onClick = {
                        encryption.onCancel()
                        isMenuExpanded = false
                    },
                )
            } else {
                // <-- AM (ENCRYPT_ONE)
                DropdownMenuItem(
                    text = { Text(text = stringResource(MR.strings.action_delete)) },
                    onClick = {
                        onClick(EpisodeDownloadAction.DELETE)
                        isMenuExpanded = false
                    },
                )
            }
        }
    }
}

// AM (TRASH) -->
/**
 * A copy that is in the trash.
 *
 * The download glyph again rather than a bin or a restore arrow: what the row
 * is saying is that the episode is still here and still one tap from being
 * usable, and the colour is what says the tap means something different. A bin
 * would read as "delete this", which is the opposite of what clicking it does.
 */
@Composable
private fun TrashedIndicator(
    enabled: Boolean,
    onClick: (EpisodeDownloadAction) -> Unit,
    fileSize: Long?,
    // AM (REDOWNLOAD)
    canRedownload: Boolean,
    modifier: Modifier = Modifier,
) {
    var isMenuExpanded by remember { mutableStateOf(false) }

    // AM (FILE_SIZE): still worth showing - space the trash is holding is the
    // reason to go and empty it.
    if (fileSize != null) {
        Text(
            text = formatFileSize(fileSize),
            maxLines = 1,
            style = MaterialTheme.typography.bodyMedium
                .copy(color = MaterialTheme.colorScheme.primary, fontSize = 12.sp),
            modifier = Modifier.padding(all = 10.dp),
        )
    }

    Box(
        modifier = modifier
            .size(IconButtonTokens.StateLayerSize)
            .commonClickable(
                enabled = enabled,
                hapticFeedback = LocalHapticFeedback.current,
                // AM (REDOWNLOAD): a trashed copy can be replaced by a better
                // one the same way a live copy can.
                onLongClick = { if (canRedownload) onClick(EpisodeDownloadAction.SHOW_QUALITIES) },
                onClick = { isMenuExpanded = true },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_download_episode_24dp),
            contentDescription = stringResource(AMMR.strings.am_label_trash),
            modifier = Modifier.size(IndicatorSize),
            tint = MaterialTheme.colorScheme.primary,
        )
        DropdownMenu(expanded = isMenuExpanded, onDismissRequest = { isMenuExpanded = false }) {
            DropdownMenuItem(
                text = { Text(text = stringResource(AMMR.strings.am_action_restore)) },
                onClick = {
                    onClick(EpisodeDownloadAction.RESTORE)
                    isMenuExpanded = false
                },
            )
            DropdownMenuItem(
                text = { Text(text = stringResource(AMMR.strings.am_action_delete_permanently)) },
                onClick = {
                    onClick(EpisodeDownloadAction.DELETE_PERMANENTLY)
                    isMenuExpanded = false
                },
            )
        }
    }
}
// <-- AM (TRASH)

// AM (FILE_SIZE) -->
private fun formatFileSize(fileSize: Long): String {
    val megaByteSize = fileSize / 1000.0 / 1000.0
    return if (megaByteSize > 900) {
        val gigaByteSize = megaByteSize / 1000.0
        "${BigDecimal(gigaByteSize).setScale(2, RoundingMode.HALF_EVEN)} GB"
    } else {
        "${BigDecimal(megaByteSize).setScale(0, RoundingMode.HALF_EVEN)} MB"
    }
}
// <-- AM (FILE_SIZE)

@Composable
private fun ErrorIndicator(
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: (EpisodeDownloadAction) -> Unit,
) {
    Box(
        modifier = modifier
            .size(IconButtonTokens.StateLayerSize)
            .commonClickable(
                enabled = enabled,
                hapticFeedback = LocalHapticFeedback.current,
                onLongClick = { onClick(EpisodeDownloadAction.START) },
                onClick = { onClick(EpisodeDownloadAction.START) },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.ErrorOutline,
            contentDescription = stringResource(MR.strings.chapter_error),
            modifier = Modifier.size(IndicatorSize),
            tint = MaterialTheme.colorScheme.error,
        )
    }
}

private fun Modifier.commonClickable(
    enabled: Boolean,
    hapticFeedback: HapticFeedback,
    onLongClick: () -> Unit,
    onClick: () -> Unit,
) = this.combinedClickable(
    enabled = enabled,
    onLongClick = {
        onLongClick()
        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
    },
    onClick = onClick,
    role = Role.Button,
    interactionSource = null,
    indication = ripple(
        bounded = false,
        radius = IconButtonTokens.StateLayerSize / 2,
    ),
)

internal val IndicatorSize = 26.dp
private val IndicatorPadding = 2.dp

// To match composable parameter name when used later
private val IndicatorStrokeWidth = IndicatorPadding

private val IndicatorModifier = Modifier
    .size(IndicatorSize)
    .padding(IndicatorPadding)
private val ArrowModifier = Modifier
    .size(IndicatorSize - 7.dp)
