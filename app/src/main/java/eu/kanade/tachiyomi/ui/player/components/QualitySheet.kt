package eu.kanade.tachiyomi.ui.player.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
// AM (MANUAL_QUALITY_PINS)
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.player.components.PlayerSheet
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.data.media.PlayableRenditions
import eu.kanade.tachiyomi.data.media.RenditionTimeline
import tachiyomi.i18n.aniyomi.AYMR
// AM (MANUAL_QUALITY_PINS)
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.components.material.DISABLED_ALPHA
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource

@Stable
sealed class HosterState(open val name: String) {
    data class Idle(override val name: String) : HosterState(name)
    data class Loading(override val name: String) : HosterState(name)
    data class Error(override val name: String) : HosterState(name)
    data class Ready(
        override val name: String,
        val videoList: List<Video>,
        val videoState: List<Video.State>,
    ) : HosterState(name)
}

// AM (MANUAL_QUALITY_PINS) -->
/**
 * The sheet's Adaptive row, for a surface whose quality setting is Adaptive.
 *
 * [selected] while nothing has been picked by hand, which is when no rendition
 * row is marked: what is playing then is auto quality's choice, not the
 * viewer's, and the row names it instead - Media3's track dialog marks "Auto"
 * and no track in the same state.
 */
@Immutable
data class AdaptiveChoice(
    val selected: Boolean,
    val onClick: () -> Unit,
)
// <-- AM (MANUAL_QUALITY_PINS)

fun HosterState.Ready.getChangedAt(index: Int, newVideo: Video, newState: Video.State): HosterState.Ready {
    return HosterState.Ready(
        name = this.name,
        videoList = this.videoList.mapIndexed { idx, video ->
            if (idx == index) newVideo else video
        },
        videoState = this.videoState.mapIndexed { idx, state ->
            if (idx == index) newState else state
        },
    )
}

@Composable
fun QualitySheet(
    isLoadingHosters: Boolean,
    hosterState: List<HosterState>,
    expandedState: List<Boolean>,
    selectedVideoIndex: Pair<Int, Int>,
    onClickHoster: (Int) -> Unit,
    onClickVideo: (Int, Int) -> Unit,
    displayHosters: Pair<Boolean, Boolean>,
    onDismissRequest: () -> Unit,
    dismissSheet: Boolean,
    modifier: Modifier = Modifier,
    // AM (MANUAL_QUALITY_PINS): null where nothing adapts.
    adaptive: AdaptiveChoice? = null,
    // AM (PLAYABLE_ON_THIS_DEVICE): false only for a cast, which plays what is
    // picked on another device.
    hideUnplayable: Boolean = true,
) {
    // AM (MANUAL_QUALITY_PINS): what auto quality is playing, for its row.
    val playingTitle = (hosterState.getOrNull(selectedVideoIndex.first) as? HosterState.Ready)
        ?.videoList?.getOrNull(selectedVideoIndex.second)?.videoTitle
    PlayerSheet(
        onDismissRequest = {
            onDismissRequest()
        },
        dismissEvent = dismissSheet,
        modifier = modifier,
    ) {
        Column {
            Text(
                text = stringResource(AYMR.strings.player_sheets_qualities_title),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(
                    top = MaterialTheme.padding.medium,
                    start = MaterialTheme.padding.medium,
                    bottom = MaterialTheme.padding.extraSmall,
                ),
            )

            AnimatedVisibility(
                visible = isLoadingHosters,
                enter = fadeIn() + slideInVertically(initialOffsetY = { it / 2 }),
                exit = fadeOut() + slideOutVertically(targetOffsetY = { it / 2 }),
            ) {
                Box(
                    modifier = modifier
                        .fillMaxWidth()
                        .padding(vertical = MaterialTheme.padding.medium),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }

            val qualitySheetPadding = PaddingValues(
                bottom = MaterialTheme.padding.medium,
                start = MaterialTheme.padding.medium,
                end = MaterialTheme.padding.medium,
            )

            AnimatedVisibility(
                visible = !isLoadingHosters,
                enter = fadeIn() + slideInVertically(
                    initialOffsetY = { it / 2 },
                ),
                exit = fadeOut() + slideOutVertically(
                    targetOffsetY = { it / 2 },
                ),
            ) {
                if (hosterState.size == 1 &&
                    hosterState.first().name == Hoster.NO_HOSTER_LIST &&
                    hosterState.first() is HosterState.Ready
                ) {
                    QualitySheetVideoContent(
                        videoList = (hosterState.first() as HosterState.Ready).videoList,
                        videoState = (hosterState.first() as HosterState.Ready).videoState,
                        selectedVideoIndex = selectedVideoIndex.second,
                        onClickVideo = onClickVideo,
                        modifier = modifier.padding(paddingValues = qualitySheetPadding),
                        // AM (MANUAL_QUALITY_PINS)
                        adaptive = adaptive,
                        playingTitle = playingTitle,
                        // AM (PLAYABLE_ON_THIS_DEVICE)
                        hideUnplayable = hideUnplayable,
                    )
                } else {
                    QualitySheetHosterContent(
                        hosterState = hosterState,
                        expandedState = expandedState,
                        selectedVideoIndex = selectedVideoIndex,
                        onClickHoster = onClickHoster,
                        onClickVideo = onClickVideo,
                        displayHosters = displayHosters,
                        modifier = modifier.padding(paddingValues = qualitySheetPadding),
                        // AM (MANUAL_QUALITY_PINS)
                        adaptive = adaptive,
                        playingTitle = playingTitle,
                        // AM (PLAYABLE_ON_THIS_DEVICE)
                        hideUnplayable = hideUnplayable,
                    )
                }
            }
        }
    }
}

// AM (ADAPTIVE_QUALITY) -->
/** This list best-first, each rendition still carrying its index in this list. */
private fun List<Video>.orderedByQuality(): List<IndexedValue<Video>> =
    RenditionTimeline.orderedByQuality(
        items = this,
        label = { it.videoTitle },
        resolution = { it.resolution },
        bitrate = { it.bitrate },
    )
// <-- AM (ADAPTIVE_QUALITY)

// AM (PLAYABLE_ON_THIS_DEVICE) -->
/**
 * This list without the renditions this device is known not to be able to
 * play, when [enabled] - see PlayableRenditions.
 *
 * [playing] stays whatever it is, because a rendition the viewer is watching
 * has to be in the list that names what they are watching: it is only ever
 * playing when nothing playable was left to choose instead.
 */
private fun List<IndexedValue<Video>>.playableHere(enabled: Boolean, playing: Int?): List<IndexedValue<Video>> {
    if (!enabled) return this
    return filter { (index, video) -> index == playing || !PlayableRenditions.isUnplayable(video) }
}
// <-- AM (PLAYABLE_ON_THIS_DEVICE)

@Composable
fun QualitySheetVideoContent(
    videoList: List<Video>,
    videoState: List<Video.State>,
    selectedVideoIndex: Int,
    onClickVideo: (Int, Int) -> Unit,
    modifier: Modifier = Modifier,
    // AM (MANUAL_QUALITY_PINS)
    adaptive: AdaptiveChoice? = null,
    playingTitle: String? = null,
    // AM (PLAYABLE_ON_THIS_DEVICE)
    hideUnplayable: Boolean = true,
) {
    // AM (ADAPTIVE_QUALITY): best first rather than in the source's own order -
    // see RenditionTimeline.orderedByQuality, which carries each rendition's
    // index in that order so the selection still addresses the right one.
    val ordered = remember(videoList, hideUnplayable, selectedVideoIndex) {
        // AM (PLAYABLE_ON_THIS_DEVICE)
        videoList.orderedByQuality().playableHere(hideUnplayable, selectedVideoIndex)
    }

    LazyColumn(modifier = modifier.fillMaxWidth()) {
        // AM (MANUAL_QUALITY_PINS)
        adaptiveRow(adaptive, playingTitle)
        items(ordered) { (videoIdx, video) ->
            VideoTrack(
                video = video,
                videoState = videoState[videoIdx],
                // AM (MANUAL_QUALITY_PINS)
                selected = adaptive?.selected != true && selectedVideoIndex == videoIdx,
                onClick = { onClickVideo(0, videoIdx) },
                noHoster = true,
            )
        }
    }
}

@Composable
fun QualitySheetHosterContent(
    hosterState: List<HosterState>,
    expandedState: List<Boolean>,
    selectedVideoIndex: Pair<Int, Int>,
    onClickHoster: (Int) -> Unit,
    onClickVideo: (Int, Int) -> Unit,
    displayHosters: Pair<Boolean, Boolean>,
    modifier: Modifier = Modifier,
    // AM (MANUAL_QUALITY_PINS)
    adaptive: AdaptiveChoice? = null,
    playingTitle: String? = null,
    // AM (PLAYABLE_ON_THIS_DEVICE)
    hideUnplayable: Boolean = true,
) {
    // AM (MANUAL_QUALITY_PINS): no rendition is the viewer's choice while
    // Adaptive is, so none is marked.
    val markedVideo = selectedVideoIndex.takeIf { adaptive?.selected != true } ?: NO_VIDEO
    val validHosters = hosterState.withIndex().filter { (_, state) ->
        state is HosterState.Idle ||
            state is HosterState.Loading ||
            (state is HosterState.Ready && state.videoList.isNotEmpty())
    }
    val failedHosters = hosterState.withIndex().filter { (_, state) ->
        state is HosterState.Error
    }
    val emptyHosters = hosterState.withIndex().filter { (_, state) ->
        state is HosterState.Ready && state.videoList.isEmpty()
    }

    LazyColumn(modifier = modifier.fillMaxWidth()) {
        // AM (MANUAL_QUALITY_PINS)
        adaptiveRow(adaptive, playingTitle)
        hosterContent(
            hosters = validHosters,
            expandedState = expandedState,
            selectedVideoIndex = selectedVideoIndex,
            onClickHoster = onClickHoster,
            onClickVideo = onClickVideo,
            // AM (MANUAL_QUALITY_PINS)
            markedVideo = markedVideo,
            // AM (PLAYABLE_ON_THIS_DEVICE)
            hideUnplayable = hideUnplayable,
        )

        if (displayHosters.first) {
            hosterContent(
                hosters = failedHosters,
                expandedState = expandedState,
                selectedVideoIndex = selectedVideoIndex,
                onClickHoster = onClickHoster,
                onClickVideo = onClickVideo,
                // AM (MANUAL_QUALITY_PINS)
                markedVideo = markedVideo,
                // AM (PLAYABLE_ON_THIS_DEVICE)
                hideUnplayable = hideUnplayable,
            )
        }

        if (displayHosters.second) {
            hosterContent(
                hosters = emptyHosters,
                expandedState = expandedState,
                selectedVideoIndex = selectedVideoIndex,
                onClickHoster = onClickHoster,
                onClickVideo = onClickVideo,
                // AM (MANUAL_QUALITY_PINS)
                markedVideo = markedVideo,
                // AM (PLAYABLE_ON_THIS_DEVICE)
                hideUnplayable = hideUnplayable,
            )
        }
    }
}

internal fun LazyListScope.hosterContent(
    hosters: List<IndexedValue<HosterState>>,
    expandedState: List<Boolean>,
    selectedVideoIndex: Pair<Int, Int>,
    onClickHoster: (Int) -> Unit,
    onClickVideo: (Int, Int) -> Unit,
    // AM (MANUAL_QUALITY_PINS): the rendition to mark, which is
    // [selectedVideoIndex] unless Adaptive is the choice.
    markedVideo: Pair<Int, Int> = selectedVideoIndex,
    // AM (PLAYABLE_ON_THIS_DEVICE)
    hideUnplayable: Boolean = true,
) {
    hosters.forEach { (hosterIdx, hoster) ->
        val isExpanded = expandedState.getOrNull(hosterIdx) ?: false

        item {
            HosterTrack(
                hoster = hoster,
                selected = selectedVideoIndex.first == hosterIdx,
                isExpanded = isExpanded,
                onClick = { onClickHoster(hosterIdx) },
            )

            AnimatedVisibility(
                visible = hoster is HosterState.Ready && isExpanded,
                enter = expandVertically(),
                exit = shrinkVertically(),
            ) {
                (hoster as? HosterState.Ready)?.let {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        // AM (ADAPTIVE_QUALITY)
                        it.videoList.orderedByQuality()
                            // AM (PLAYABLE_ON_THIS_DEVICE)
                            .playableHere(
                                enabled = hideUnplayable,
                                playing = selectedVideoIndex.second.takeIf { selectedVideoIndex.first == hosterIdx },
                            )
                            .forEach { (videoIdx, video) ->
                                VideoTrack(
                                    video = video,
                                    videoState = hoster.videoState[videoIdx],
                                    // AM (MANUAL_QUALITY_PINS)
                                    selected = markedVideo == Pair(hosterIdx, videoIdx),
                                    onClick = { onClickVideo(hosterIdx, videoIdx) },
                                    noHoster = false,
                                )
                            }
                    }
                }
            }
        }
    }
}

// AM (MANUAL_QUALITY_PINS) -->
/** No rendition, for a sheet where none is the viewer's pick. */
private val NO_VIDEO = -1 to -1

/**
 * The Adaptive row at the top of the list, naming what auto quality is playing
 * while it is the choice. Styled as a rendition row, since it sits among them.
 */
private fun LazyListScope.adaptiveRow(adaptive: AdaptiveChoice?, playingTitle: String?) {
    adaptive ?: return
    item {
        val label = stringResource(AMMR.strings.player_pref_video_quality_adaptive)
        Text(
            text = if (adaptive.selected && playingTitle != null) {
                stringResource(AMMR.strings.am_quality_adaptive_playing, label, playingTitle)
            } else {
                label
            },
            fontStyle = if (adaptive.selected) FontStyle.Italic else FontStyle.Normal,
            fontWeight = if (adaptive.selected) FontWeight.ExtraBold else FontWeight.Normal,
            style = MaterialTheme.typography.bodyMedium,
            color = if (adaptive.selected) MaterialTheme.colorScheme.primary else Color.Unspecified,
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = adaptive.onClick)
                .padding(vertical = MaterialTheme.padding.small),
        )
    }
}
// <-- AM (MANUAL_QUALITY_PINS)

@Composable
fun HosterTrack(
    hoster: HosterState,
    selected: Boolean,
    isExpanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .height(32.dp)
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = hoster.name,
            fontStyle = if (selected) FontStyle.Italic else FontStyle.Normal,
            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Normal,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(end = MaterialTheme.padding.small),
        )

        when (hoster) {
            is HosterState.Idle -> {
                Text(
                    text = stringResource(AYMR.strings.player_hoster_tap_to_load),
                    modifier = Modifier.alpha(DISABLED_ALPHA),
                )
            }
            is HosterState.Error -> {
                Text(
                    text = stringResource(AYMR.strings.player_hoster_failed),
                    modifier = Modifier.alpha(DISABLED_ALPHA),
                )
                Spacer(modifier = Modifier.weight(1f))
                Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.error)
            }
            is HosterState.Loading -> {
                Spacer(modifier = Modifier.weight(1f))
                CircularProgressIndicator(
                    modifier = Modifier.then(Modifier.size(24.dp)),
                    strokeWidth = 2.dp,
                )
            }
            is HosterState.Ready -> {
                Text(
                    text = pluralStringResource(
                        AYMR.plurals.hoster_video_count,
                        hoster.videoList.size,
                        hoster.videoList.size,
                    ),
                    modifier = Modifier.alpha(DISABLED_ALPHA),
                )
                Spacer(modifier = Modifier.weight(1f))
                if (isExpanded) {
                    Icon(Icons.Default.KeyboardArrowUp, null)
                } else {
                    Icon(Icons.Default.KeyboardArrowDown, null)
                }
            }
        }
    }
}

@Composable
fun VideoTrack(
    video: Video,
    videoState: Video.State,
    selected: Boolean,
    onClick: () -> Unit,
    noHoster: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        if (noHoster) {
            VideoText(
                video = video,
                selected = selected,
                noHoster = true,
                modifier = Modifier.weight(1f),
            )
            VideoIcon(
                videoState = videoState,
                noHoster = true,
            )
        } else {
            VideoIcon(
                videoState = videoState,
                noHoster = false,
            )
            VideoText(
                video = video,
                selected = selected,
                noHoster = false,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun VideoIcon(
    videoState: Video.State,
    noHoster: Boolean,
) {
    Box(
        modifier = Modifier.size(if (noHoster) 28.dp else 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        when (videoState) {
            Video.State.QUEUE, Video.State.READY -> {}
            Video.State.LOAD_VIDEO -> {
                CircularProgressIndicator(
                    modifier = Modifier.fillMaxSize(),
                    strokeWidth = 2.dp,
                )
            }
            Video.State.ERROR -> {
                Icon(
                    Icons.Default.ErrorOutline,
                    null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun VideoText(
    video: Video,
    selected: Boolean,
    noHoster: Boolean,
    modifier: Modifier = Modifier,
) {
    Text(
        text = video.videoTitle,
        fontStyle = if (selected) FontStyle.Italic else FontStyle.Normal,
        fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Normal,
        style = MaterialTheme.typography.bodyMedium,
        color = if (selected) MaterialTheme.colorScheme.primary else Color.Unspecified,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .padding(
                vertical = if (noHoster) MaterialTheme.padding.small else MaterialTheme.padding.extraSmall,
            ),
    )
}
