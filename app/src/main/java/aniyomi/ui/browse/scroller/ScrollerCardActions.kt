package aniyomi.ui.browse.scroller

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import animiru.domain.player.model.slotCapacity
import eu.kanade.presentation.anime.EpisodeOptionsDialogScreen
import eu.kanade.presentation.anime.components.EpisodeDownloadAction
import eu.kanade.presentation.anime.components.EpisodeDownloadIndicator
import eu.kanade.presentation.components.FileEncryption
import eu.kanade.presentation.components.NavigatorAdaptiveSheet
import eu.kanade.presentation.components.fileEncryptionOf
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import tachiyomi.domain.anime.model.Anime
import tachiyomi.i18n.MR
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.source.local.isLocal

// AM (SCROLLER_CARD_ACTIONS_ROW) -->
/**
 * One button in a card's action row, whoever it belongs to.
 *
 * A source's own actions (a like, a bookmark) and the app's (WebView, download)
 * are the same thing to the row: something that takes a slot and draws itself.
 * Going through one type is what lets one layout decide where all of them go
 * and what happens when they do not fit, rather than each kind claiming a
 * corner of its own and nothing knowing about the others.
 *
 * [content] is the button exactly as it is drawn, so one that overflows into
 * the menu is still that button - with its own state, its own long press and
 * its own menu - rather than a menu item that is a second copy of it.
 */
class ScrollerCardAction(
    val key: String,
    val content: @Composable () -> Unit,
)

/**
 * A card's action row: [start] packed from the left edge, [end] from the right,
 * each listed edge first.
 *
 * Each half holds as many slots as half the row is wide - the same capacity
 * rule the player's own bottom bar measures with (slotCapacity). Whatever does
 * not fit goes behind an overflow button, which takes the innermost slot of the
 * end half: the edges are where the buttons a hand reaches for are, so those
 * are the ones kept.
 */
@Composable
fun ScrollerCardActionRow(
    start: List<ScrollerCardAction>,
    end: List<ScrollerCardAction>,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val regionWidth = maxWidth
        val perSide = with(density) {
            slotCapacity(
                regionWidthPx = (regionWidth / 2).roundToPx(),
                anchorsWidthPx = 0,
                minSlotWidthPx = ScrollerActionSlotWidth.roundToPx(),
            )
        }
        val layout = splitActionRow(start, end, perSide)

        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                layout.start.forEach { action -> key(action.key) { action.content() } }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (layout.overflow.isNotEmpty()) ScrollerActionOverflow(layout.overflow)
                // Edge first in the list, so drawn reversed to end at the edge.
                layout.end.asReversed().forEach { action -> key(action.key) { action.content() } }
            }
        }
    }
}

/** What each half of the row shows, and what went behind the overflow button. */
internal data class ActionRowLayout<T>(
    val start: List<T>,
    val end: List<T>,
    val overflow: List<T>,
)

/**
 * Splits the row by [perSide] slots a half. Pure, so the rule can be read and
 * tested apart from the drawing: everything fits, or the end half gives its
 * innermost slot to the overflow button and both halves' extras go behind it.
 */
internal fun <T> splitActionRow(start: List<T>, end: List<T>, perSide: Int): ActionRowLayout<T> {
    if (start.size <= perSide && end.size <= perSide) return ActionRowLayout(start, end, emptyList())
    val endRoom = (perSide - 1).coerceAtLeast(0)
    return ActionRowLayout(
        start = start.take(perSide),
        end = end.take(endRoom),
        overflow = start.drop(perSide) + end.drop(endRoom),
    )
}

@Composable
private fun ScrollerActionOverflow(actions: List<ScrollerCardAction>) {
    var expanded by remember { mutableStateOf(false) }
    // Boxed with its button: a DropdownMenu opens from its parent, and anchored
    // to the whole row it would open away from the button that was tapped.
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(
                imageVector = Icons.Filled.MoreHoriz,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            // The buttons themselves, in one row - see ScrollerCardAction.
            Row(verticalAlignment = Alignment.CenterVertically) {
                actions.forEach { action -> key(action.key) { action.content() } }
            }
        }
    }
}

/** A row slot: the Material touch target every button in it is drawn at. */
private val ScrollerActionSlotWidth = 48.dp

/**
 * Opens the card's page in the app's WebView - the entry screen's own globe,
 * drawn the way the row's other unselected buttons are.
 */
@Composable
fun ScrollerWebViewButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(
            imageVector = Icons.Outlined.Public,
            contentDescription = stringResource(MR.strings.action_open_in_web_view),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * A listing card's download button: the entry screen's own indicator, over the
 * episode the card plays.
 *
 * The state and the actions are the feed's (see
 * ScrollerPlaybackState.downloadState), so a download started here is the same
 * queue entry the entry screen shows, and one started there shows here.
 * Holding it opens the sheet the entry screen's does - see
 * AM (SCROLLER_DOWNLOAD_HOLD) below.
 */
@Composable
fun ScrollerListingDownloadButton(
    playback: ScrollerPlaybackState,
    anime: Anime,
    source: AnimeSource,
    enabled: Boolean,
) {
    val download by remember(playback, anime.id) { playback.downloadState(anime) }
        .collectAsState(initial = ScrollerPlaybackState.CardDownload.None)
    // AM (SCROLLER_DOWNLOAD_HOLD) -->
    // What the entry screen opens on the same hold: the qualities to download,
    // copy or play, and encrypting the copy there is. That sheet is asked for an
    // episode, which a listing entry has no row of until something fetches it.
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var held by remember(anime.id) { mutableStateOf<ScrollerPlaybackState.HeldDownload?>(null) }
    var isAsking by remember(anime.id) { mutableStateOf(false) }
    // <-- AM (SCROLLER_DOWNLOAD_HOLD)
    EpisodeDownloadIndicator(
        enabled = enabled,
        downloadStateProvider = { download.state },
        downloadProgressProvider = { download.progress },
        onClick = { action ->
            // AM (SCROLLER_DOWNLOAD_HOLD)
            if (action == EpisodeDownloadAction.SHOW_QUALITIES) {
                if (!isAsking) {
                    isAsking = true
                    scope.launch {
                        try {
                            held = playback.heldDownload(anime, source)
                            if (held == null) context.toast(AYMR.strings.no_episodes_error)
                        } finally {
                            isAsking = false
                        }
                    }
                }
            } else {
                playback.runDownloadAction(anime, source, action)
            }
        },
        fileSize = null,
        // AM (SCROLLER_DOWNLOAD_HOLD): the entry screen's rule.
        canRedownload = !anime.isLocal(),
        // AM (ENCRYPT_ONE)
        encryption = download.episodeId?.let { fileEncryptionOf(it) } ?: FileEncryption(),
    )
    // AM (SCROLLER_DOWNLOAD_HOLD) -->
    held?.let { target ->
        val dismiss = { held = null }
        EpisodeOptionsDialogScreen.onDismissDialog = dismiss
        NavigatorAdaptiveSheet(
            screen = EpisodeOptionsDialogScreen(
                useExternalDownloader = remember { context.appGraph.downloadPreferences.useExternalDownloader.get() },
                episodeTitle = target.episode.name,
                episodeId = target.episode.id,
                animeId = anime.id,
                sourceId = source.id,
                replaceExisting = target.replacesExisting,
            ),
            onDismissRequest = dismiss,
        )
    }
    // <-- AM (SCROLLER_DOWNLOAD_HOLD)
}
// <-- AM (SCROLLER_CARD_ACTIONS_ROW)
